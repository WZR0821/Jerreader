// Jerreader 2.10.0 R5 拍照导入 —— 一批照片的纯逻辑（不碰文件、图片解码、线程；安卓的 PhotoScanSession 在外面调它）。
// 对应 notes/R5-design.md 第 1、2、4 节：排序、批内方向回填、需要留意的页和提示文字、跨页切开后每页的初始框、
// 照片坐标和“摆正后显示坐标”的互换、云端建议框的本机核对。iOS 的同一套逻辑在 Swift 里各写一份（两端行为一致，不共享代码）。
//
// 坐标约定：
// - 所有 Quad 都在“处理用的照片”坐标里：长边 ≤3200、已按 EXIF 转正、照片方位（左上、右上、右下、左下），尺寸见 PhotoScanPhoto.width/height。
// - 摆正后的显示（调框页）：照片顺时针转 quarters 个 90° 再按 scale 缩放，见 UprightTransform。

package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 一张加入的照片（处理时用的是长边 ≤3200 的版本；width/height 是那个版本的像素尺寸）。 */
class PhotoScanPhoto(
    val id: String,
    /** 临时目录里的原照片文件路径。 */
    val path: String,
    /** EXIF 拍摄时间（把当地时间当 UTC 换成的毫秒，只用来排先后）；没有为 null。 */
    val captureTime: Long?,
    /** 选取顺序（同一批里从 0 起，后来继续加的接着排）。 */
    val pickIndex: Int,
    val focal35: Double?,
    val width: Int,
    val height: Int,
    val autoGuess: PageQuadGuess,
    /** estimatePageAspect 的结果（宽/高，取竖放）；找不到页面为 null。 */
    val aspectEstimate: Double?,
)

/** 校对页上的一页（一张照片切成两页时有两个，indexInPhoto 按核心给的阅读顺序）。 */
data class PhotoScanPage(
    val id: String,
    val photoId: String,
    val indexInPhoto: Int,
    /** 自动找的框（照片坐标、照片方位）；切成两页的照片，每页是该页四角映射回照片的框。 */
    val autoQuad: Quad,
    /** 用户调过的框；没调过为 null。 */
    val userQuad: Quad?,
    /** 云端建议框（已本机核对）；没有为 null。只在调框页显示成“AI 建议”，不自动采用。 */
    val aiQuad: Quad?,
    /** 摆正这页要顺时针转几个 90°（0–3）：自动判的，或调框页重做时给定的。 */
    val orientation: Int,
    /** 用户在校对页点“转 90°”的次数（0–3）；输出文件已经转过了。 */
    val rotationSteps: Int,
    /** 方向没有证据，是按同批多数或默认定的，请用户确认。 */
    val orientationDoubtful: Boolean,
    val hints: List<String>,
    val needsAttention: Boolean,
    /** 输出页 PNG 的路径；处理中或失败为 null。 */
    val outputPath: String?,
    val outputWidth: Int,
    val outputHeight: Int,
    val isGray: Boolean,
    /** 走了本机模型展平。 */
    val deep: Boolean,
    val isProcessing: Boolean,
) {
    /** 调框页摆正照片、以及重做时给核心的方向：自动方向加上用户转的次数。 */
    val uprightQuarters: Int get() = ((orientation + rotationSteps) % 4 + 4) % 4

    val outputSize: Pair<Int, Int>? get() = if (outputPath == null) null else Pair(outputWidth, outputHeight)

    /** 卡片上图下那行灰字：第一条提示；没有写“已自动矫正”。 */
    val displayHint: String get() = hints.firstOrNull() ?: PhotoScanRules.HINT_OK
}

/** 一张照片的方向判断，批内回填用。 */
class PhotoScanOrientationVote(
    val quarters: Int,
    val confident: Boolean,
    /** 四个方向里最高的识字分（没识的算 0）。 */
    val maxScore: Double,
)

/**
 * [fraction] 记录整批两步的进度。校对页各阶段分别按已找边和已处理的张数显示。
 * [processed] 包含已处理或跳过的照片，不把刚开始的第一张算作完成。
 */
data class PhotoScanProgress(
    val processed: Int = 0,
    val total: Int = 0,
    val fraction: Float = 0f,
    /** 还在读取、找边、估长宽比（这时 processed 还是 0）。 */
    val analyzing: Boolean = false,
    val running: Boolean = false,
    val analyzed: Int = 0,
    val check: Check? = null,
) {
    enum class Check { ORIENTATION, SUGGESTIONS }

    /** The last processed photo can still be followed by a batch check. */
    val text: String get() = when (check) {
        Check.ORIENTATION -> "正在复核照片方向…"
        Check.SUGGESTIONS -> "正在核对边框建议…"
        null -> when {
            analyzing -> "正在查找页面边框 ${analyzed.coerceAtMost(total)}/$total"
            processed == 0 && total > 0 -> "正在处理第 1 张，共 $total 张"
            else -> "已处理 $processed/$total"
        }
    }

    companion object {
        /** 找边阶段：[analyzed] 张已经读完找完边。 */
        fun analyzing(analyzed: Int, total: Int): PhotoScanProgress =
            PhotoScanProgress(0, total, fractionOf(analyzed, total), analyzing = true, running = true, analyzed = analyzed)

        /** 逐张处理阶段：[processed] 张已经处理完（含打不开而跳过的）；找边的 [total] 步都做完了。 */
        fun scanning(processed: Int, total: Int): PhotoScanProgress =
            PhotoScanProgress(processed, total, fractionOf(total + processed, total), analyzing = false, running = true)

        fun finished(total: Int): PhotoScanProgress = PhotoScanProgress(total, total, 1f)

        private fun fractionOf(unitsDone: Int, total: Int): Float =
            if (total <= 0) 0f else minOf(1f, unitsDone.toFloat() / (2 * total))
    }
}

/**
 * 摆正后显示的坐标换算：照片（photoW×photoH，长边 ≤3200）顺时针转 quarters 个 90°，再乘 scale。
 * 调框页的图可以比 3200 小（省内存），scale = 显示用图的宽 / 照片宽（转之前）。
 */
class UprightTransform(val photoW: Int, val photoH: Int, val quarters: Int, val scale: Double = 1.0) {
    private val q = ((quarters % 4) + 4) % 4
    /** 摆正后的图（scale 之前）的宽高。 */
    val uprightW: Int get() = if (q % 2 == 0) photoW else photoH
    val uprightH: Int get() = if (q % 2 == 0) photoH else photoW
    val displayWidth: Double get() = uprightW * scale
    val displayHeight: Double get() = uprightH * scale

    fun toDisplay(p: Pt): Pt = rotatePoint90(p, photoW.toDouble(), photoH.toDouble(), q) * scale

    fun fromDisplay(d: Pt): Pt = rotatePoint90(d * (1 / scale), uprightW.toDouble(), uprightH.toDouble(), (4 - q) % 4)

    /** 照片方位的框 → 显示方位（左上、右上、右下、左下按显示图重新排）。 */
    fun toDisplay(quad: Quad): Quad = Quad(quad.corners.map { toDisplay(it) }).reordered(q)

    /** 显示方位的框 → 照片方位。 */
    fun fromDisplay(quad: Quad): Quad = Quad(quad.corners.map { fromDisplay(it) }).reordered(-q)
}

object PhotoScanRules {
    const val HINT_OK = "已自动矫正"
    const val HINT_DOUBTFUL = "这页没认出字，方向是按同批其它页定的，请确认"
    const val CAPTION_DEFAULT = "拖动四角或四边调整页面范围"

    /** 最长边上限（照片进核心之前先缩到这个）。 */
    const val MAX_PHOTO_LONG = 3200

    /** 云端建议框的送图长边上限。 */
    const val CLOUD_LONG = 1024

    /**
     * 排序（照 iOS PhotoScanBatch.order）：全部照片都有拍摄时间才按时间排，同时间按选取顺序；
     * 只要有一张没有拍摄时间，整批按选取顺序（有的有时间、有的没有，没有可靠的办法混排）。
     * 返回的是照片 id 的顺序。
     */
    fun sortedPhotoIds(photos: Collection<PhotoScanPhoto>): List<String> {
        val allTimed = photos.isNotEmpty() && photos.all { it.captureTime != null }
        return photos.sortedWith(Comparator { a, b ->
            val ta = a.captureTime
            val tb = b.captureTime
            if (allTimed && ta != null && tb != null && ta != tb) ta.compareTo(tb) else a.pickIndex.compareTo(b.pickIndex)
        }).map { it.id }
    }

    /** EXIF 的“2026:12:10 14:03:07”→ 毫秒（当地时间按 UTC 算，只用来比先后）；格式不对返回 null。 */
    fun parseExifTime(text: String?, subSeconds: String? = null): Long? {
        val t = text?.trim() ?: return null
        if (t.length < 19) return null
        fun num(from: Int, to: Int): Int? = t.substring(from, to).toIntOrNull()
        val y = num(0, 4) ?: return null
        val mo = num(5, 7) ?: return null
        val d = num(8, 10) ?: return null
        val h = num(11, 13) ?: return null
        val mi = num(14, 16) ?: return null
        val s = num(17, 19) ?: return null
        if (y < 1970 || mo !in 1..12 || d !in 1..31 || h !in 0..23 || mi !in 0..59 || s !in 0..60) return null
        // 公历日期 → 1970-01-01 起的天数（Howard Hinnant 的 days_from_civil）
        val yy = if (mo <= 2) y - 1 else y
        val era = yy / 400
        val yoe = yy - era * 400
        val mp = (mo + 9) % 12
        val doy = (153 * mp + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era.toLong() * 146097 + doe - 719468
        var ms = ((days * 24 + h) * 60 + mi) * 60L * 1000 + s * 1000L
        // 亚秒位（“07”“070”都按小数点后的数字读）：同一秒连拍时用来分先后
        val sub = subSeconds?.trim()?.takeWhile { it.isDigit() }?.take(3)
        if (!sub.isNullOrEmpty()) ms += (sub.padEnd(3, '0')).toLong()
        return ms
    }

    /** 批内长宽比：照片估计的中位数，不到 3 张为 null。 */
    fun batchAspect(photos: Collection<PhotoScanPhoto>): Double? =
        batchPageAspect(photos.mapNotNull { it.aspectEstimate })

    /**
     * 批内方向回填：照 EvalRun 的做法。有把握的照片投票，多数方向 maj（并列取小号）；
     * 要重跑的是“完全没证据”的：不确定、方向和 maj 不同、最高识字分 < 3。没有任何有把握的照片时返回 null。
     */
    fun majorityOrientation(votes: Collection<PhotoScanOrientationVote>): Int? {
        val n = IntArray(4)
        for (v in votes) if (v.confident) n[((v.quarters % 4) + 4) % 4] += 1
        var best = -1
        for (k in 0 until 4) if (n[k] > 0 && (best < 0 || n[k] > n[best])) best = k
        return if (best < 0) null else best
    }

    /** candidates 里要用多数方向整张重跑的照片 id（保持 candidates 的顺序）。 */
    fun backfillTargets(candidates: List<String>, votes: Map<String, PhotoScanOrientationVote>, majority: Int?): List<String> {
        if (majority == null) return emptyList()
        return candidates.filter { id ->
            val v = votes[id] ?: return@filter false
            !v.confident && v.quarters != majority && v.maxScore < 3
        }
    }

    private val framingHints: Set<String> by lazy {
        QualityReport().apply { pageCutOff = true; lowContrastBackground = true; orientationUnsure = true }.hints.toSet()
    }

    /** findPageQuad 的原因 → 校对页和调框页上的中文文案。 */
    fun reasonText(reason: String): String = when (reason) {
        "没找到页面" -> "没找到页面，请手动调整边框"
        "四角置信度低" -> "四角不太确定，请确认边框"
        "背景和纸颜色接近" -> "背景和纸颜色接近，请确认边框"
        "手指压画面" -> "手指挡住了部分画面，建议重拍"
        "页面没拍全" -> "这一页没拍全，建议重拍"
        else -> reason
    }

    /**
     * 一页的提示文字：质量提示（核心给的顺序）→ 方向存疑 → findPageQuad 的原因（和质量提示重复的不再加）。
     * userAdjusted：用户已经手动调过框，只留和框、方向无关的提示（糊、暗、反光、手指），原因也不再列。
     */
    fun buildHints(quality: QualityReport, guess: PageQuadGuess?, doubtful: Boolean, userAdjusted: Boolean): List<String> {
        val out = ArrayList<String>()
        for (h in quality.hints) {
            if (userAdjusted && h in framingHints) continue
            out.add(h)
        }
        if (!userAdjusted) {
            if (doubtful && HINT_DOUBTFUL !in out) out.add(HINT_DOUBTFUL)
            if (guess != null && guess.suggestAdjust) {
                for (r in guess.reasons) {
                    val dup = (r == "背景和纸颜色接近" && quality.lowContrastBackground) ||
                        (r == "页面没拍全" && quality.pageCutOff) ||
                        (r == "手指压画面" && quality.fingerOverContent)
                    if (dup) continue
                    val t = reasonText(r)
                    if (t !in out) out.add(t)
                }
            }
        }
        return out
    }

    /** 调框页顶部一行：拿不准时写第一条原因，否则写默认说明。 */
    fun frameCaption(photo: PhotoScanPhoto, page: PhotoScanPage): String {
        if (page.userQuad == null) {
            val g = photo.autoGuess
            if (g.suggestAdjust && g.reasons.isNotEmpty()) return reasonText(g.reasons[0])
            if (page.needsAttention && page.hints.isNotEmpty()) return page.hints[0]
        }
        return CAPTION_DEFAULT
    }

    /** 输出页（单位正方形 → 照片坐标的映射）四角映射回照片，再排成照片方位。quarters = 这页摆正顺时针转了几个 90°。 */
    fun photoQuadFromUpright(map: PageMap, quarters: Int): Quad =
        Quad(map.point(0.0, 0.0), map.point(1.0, 0.0), map.point(1.0, 1.0), map.point(0.0, 1.0)).reordered(-quarters)

    /**
     * 一张照片的核心结果 → 校对页上的页。outputPaths 与 result.pages 一一对应。
     * rerunDoubtful：这张是被批内回填按多数方向重跑的（标方向存疑）。
     */
    fun pagesFromResult(photo: PhotoScanPhoto, result: ScanResult, outputPaths: List<String>, rerunDoubtful: Boolean): List<PhotoScanPage> {
        require(outputPaths.size == result.pages.size) { "输出文件数 ${outputPaths.size} 和页数 ${result.pages.size} 不一致" }
        val q = result.orientation.quarters
        val doubtful = rerunDoubtful || result.quality.orientationUnsure
        val hints = buildHints(result.quality, photo.autoGuess, doubtful, userAdjusted = false)
        val attention = photo.autoGuess.suggestAdjust || hints.isNotEmpty() || doubtful
        val single = result.pages.size == 1
        return result.pages.mapIndexed { i, p ->
            val auto = if (single || i >= result.pageMaps.size) photo.autoGuess.quad else photoQuadFromUpright(result.pageMaps[i], q)
            PhotoScanPage(
                id = pageId(photo.id, i), photoId = photo.id, indexInPhoto = i,
                autoQuad = auto, userQuad = null, aiQuad = null,
                orientation = q, rotationSteps = 0, orientationDoubtful = doubtful,
                hints = hints, needsAttention = attention,
                outputPath = outputPaths[i], outputWidth = p.image.width, outputHeight = p.image.height,
                isGray = p.isGray, deep = result.deep, isProcessing = false,
            )
        }
    }

    /** 调框重做后的页：框和方向按用户给的，提示只留和框无关的，不再需要留意（除非还有糊、暗、反光、手指）。 */
    fun pageAfterRescan(old: PhotoScanPage, quad: Quad, orientation: Int, result: ScanResult, outputPath: String): PhotoScanPage {
        val p = result.pages.first()
        val hints = buildHints(result.quality, null, doubtful = false, userAdjusted = true)
        return old.copy(
            userQuad = quad, orientation = ((orientation % 4) + 4) % 4, rotationSteps = 0, orientationDoubtful = false,
            hints = hints, needsAttention = hints.isNotEmpty(),
            outputPath = outputPath, outputWidth = p.image.width, outputHeight = p.image.height,
            isGray = p.isGray, deep = result.deep, isProcessing = false,
        )
    }

    fun processingPlaceholder(photo: PhotoScanPhoto): PhotoScanPage = PhotoScanPage(
        id = pageId(photo.id, 0), photoId = photo.id, indexInPhoto = 0,
        autoQuad = photo.autoGuess.quad, userQuad = null, aiQuad = null,
        orientation = 0, rotationSteps = 0, orientationDoubtful = false,
        hints = emptyList(), needsAttention = false,
        outputPath = null, outputWidth = 0, outputHeight = 0, isGray = false, deep = false, isProcessing = true,
    )

    fun pageId(photoId: String, index: Int): String = "$photoId-$index"

    /**
     * 云端建议框的本机核对。normalized：云端返回的四点，在“摆正后的图”里按宽高归一（0–1），顺序左上、右上、右下、左下。
     * 不合格返回 null：不是四个有限数、不是凸四边形、面积 < 10%、任一点出图 2% 以上。合格的点钳进图内并排成顺时针、从左上起，再换回照片坐标和方位。
     */
    fun validatedAiQuad(normalized: List<Pt>, transform: UprightTransform): Quad? {
        if (normalized.size != 4) return null
        for (p in normalized) {
            if (!p.x.isFinite() || !p.y.isFinite()) return null
            if (p.x < -0.02 || p.x > 1.02 || p.y < -0.02 || p.y > 1.02) return null
        }
        val clamped = normalized.map { Pt(min(1.0, max(0.0, it.x)), min(1.0, max(0.0, it.y))) }
        // 同 iOS：核对前先按（左上、右上、右下、左下）排好（云端那一层已经要求顺时针，这里是第二道）。
        val unit = Quad(orderClockwise(clamped))
        if (!unit.isConvex) return null
        // 单位正方形里的面积就是占整张图的比例
        if (abs(unit.signedArea) < 0.10) return null
        if (unit.signedArea < 0) return null
        val w = transform.uprightW.toDouble()
        val h = transform.uprightH.toDouble()
        val inUpright = Quad(unit.corners.map { Pt(it.x * w, it.y * h) })
        val photoPts = inUpright.corners.map { rotatePoint90(it, w, h, (4 - transform.quarters % 4) % 4) }
        return Quad(photoPts).reordered(-transform.quarters)
    }

    /** 假名 U+3041–309F、U+30A0–30FF、U+31F0–31FF；汉字 U+4E00–9FFF、U+3400–4DBF。识字器给每行 TextObservation 时数字用。 */
    fun countKanaKanji(text: String): Pair<Int, Int> {
        var kana = 0
        var kanji = 0
        for (ch in text) {
            val v = ch.code
            if (v in 0x3041..0x309F || v in 0x30A0..0x30FF || v in 0x31F0..0x31FF) kana += 1
            else if (v in 0x4E00..0x9FFF || v in 0x3400..0x4DBF) kanji += 1
        }
        return Pair(kana, kanji)
    }

    /** 调框页“完成”可点的条件：框是凸四边形且面积 ≥ 5%（占照片）。 */
    fun frameIsAcceptable(quad: Quad, photoW: Int, photoH: Int): Boolean =
        quad.isConvex && abs(quad.signedArea) >= 0.05 * photoW.toDouble() * photoH.toDouble()
}

/**
 * 一批照片的状态（纯数据，不是线程安全的：调用方自己加锁）。
 * 照片按“拍摄时间 → 选取顺序”排；页按照片顺序再按 indexInPhoto 排。
 */
class PhotoScanBatch {
    private val photoMap = LinkedHashMap<String, PhotoScanPhoto>()
    private val pageMap = LinkedHashMap<String, PhotoScanPage>()
    private val votes = HashMap<String, PhotoScanOrientationVote>()
    private var nextPick = 0

    /** 下一张加入的照片的选取序号。 */
    fun takePickIndex(): Int = nextPick++

    val photos: List<PhotoScanPhoto> get() = PhotoScanRules.sortedPhotoIds(photoMap.values).map { photoMap.getValue(it) }

    fun photo(id: String): PhotoScanPhoto? = photoMap[id]

    fun page(id: String): PhotoScanPage? = pageMap[id]

    fun pagesOf(photoId: String): List<PhotoScanPage> =
        pageMap.values.filter { it.photoId == photoId }.sortedBy { it.indexInPhoto }

    /** 校对页显示和成册用的顺序。 */
    fun orderedPages(): List<PhotoScanPage> {
        val order = PhotoScanRules.sortedPhotoIds(photoMap.values)
        val byPhoto = pageMap.values.groupBy { it.photoId }
        return order.flatMap { id -> (byPhoto[id] ?: emptyList()).sortedBy { it.indexInPhoto } }
    }

    fun addPhoto(photo: PhotoScanPhoto) {
        photoMap[photo.id] = photo
    }

    /** 整张照片的页换成 pages（先删这张照片原有的页）。 */
    fun setPhotoPages(photoId: String, pages: List<PhotoScanPage>) {
        val it = pageMap.entries.iterator()
        while (it.hasNext()) if (it.next().value.photoId == photoId) it.remove()
        for (p in pages) pageMap[p.id] = p
    }

    /** 改一页；页已经不在了（被删）返回 null。 */
    fun updatePage(pageId: String, f: (PhotoScanPage) -> PhotoScanPage): PhotoScanPage? {
        val old = pageMap[pageId] ?: return null
        val new = f(old)
        pageMap[pageId] = new
        return new
    }

    class Removed(val page: PhotoScanPage, val photo: PhotoScanPhoto?)

    /** 删一页；这张照片没有别的页了，照片也一并删掉（photo 不为 null 表示照片被删）。 */
    fun removePage(pageId: String): Removed? {
        val p = pageMap.remove(pageId) ?: return null
        val left = pageMap.values.any { it.photoId == p.photoId }
        if (left) return Removed(p, null)
        val photo = photoMap.remove(p.photoId)
        votes.remove(p.photoId)
        return Removed(p, photo)
    }

    fun recordVote(photoId: String, vote: PhotoScanOrientationVote) {
        votes[photoId] = vote
    }

    fun majorityOrientation(): Int? = PhotoScanRules.majorityOrientation(votes.values)

    /** candidates 里要按多数方向重跑的照片 id。 */
    fun backfillTargets(candidates: List<String>): List<String> =
        PhotoScanRules.backfillTargets(candidates, votes, majorityOrientation())

    fun batchAspect(): Double? = PhotoScanRules.batchAspect(photoMap.values)

    val attentionCount: Int get() = pageMap.values.count { it.needsAttention }

    val isEmpty: Boolean get() = pageMap.isEmpty()
}

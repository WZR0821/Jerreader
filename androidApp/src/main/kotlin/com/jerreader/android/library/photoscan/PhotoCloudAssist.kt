package com.jerreader.android.library.photoscan

import android.graphics.Bitmap
import android.graphics.Matrix
import com.jerreader.android.comic.ComicVisionAIService
import com.jerreader.android.translation.AIAPIStyle
import com.jerreader.android.translation.AIProviderKind
import com.jerreader.android.translation.AIRequestTuning
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.android.translation.DirectAIConfiguration
import com.jerreader.android.translation.usageTarget
import com.jerreader.android.translation.usageWire
import com.jerreader.android.usage.AIUsageMeter
import com.jerreader.android.usage.declaringAIFeature
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsageAccumulator
import com.jerreader.shared.scan.Pt
import com.jerreader.shared.scan.Quad
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

// 云端看图辅助（2.10.0 拍照导入，设计第 4 节）：自动找边拿不准的页，把摆正后缩到长边 ≤1024 的照片
// 发给用户配置的看图模型，要它给出页面四角；本机核对（凸四边形、面积 ≥10%、不出图 2% 以上），
// 合格的换算回照片坐标，由调框页显示成“AI 建议”按钮，从不自动采用。方向不用云端的。失败一律静默。
// 提示词、返回格式、核对宽严和关思考的范围都照 iOS PhotoScanCloudAssist（R5 一致性审查 A10）。


/** 云端回答里用得上的部分（只要四角）。 */
class PhotoCloudAssistAnswer(val corners: List<Pt>)

object PhotoCloudAssistProtocol {
    /** 发出的小图长边上限。 */
    const val MAX_SIDE = 1_024

    const val JPEG_QUALITY = 80

    /** 四边形面积至少占整图的比例。 */
    const val MIN_AREA_FRACTION = 0.10

    /** 角点出图不超过这一比例（按图宽、图高各自算）。 */
    const val MAX_OUTSIDE_FRACTION = 0.02

    /** 系统提示：照 iOS PhotoScanCloudAssist.prompt。发出去的图已经摆正，所以不问方向和跨页。 */
    const val SYSTEM_PROMPT: String =
        "你是文档扫描助手。图里是一张用手机拍的书页照片，已经摆正（文字方向正确）。" +
            "照片里可能有桌布、手指、旁边的书页。请找出主体书页（占画面最大、内容最完整的那一页；完整的左右跨页算一整张）。" +
            "沿着主体书页的纸边（纸和桌布、纸和旁边书页的交界，不是画格的黑框）给出四个角的像素坐标。" +
            """只输出一个 JSON，不要别的文字：{"unit":"px","corners":{"tl":[x,y],"tr":[x,y],"br":[x,y],"bl":[x,y]}}"""

    /** 问题：图的宽高和坐标约定（照 iOS）。 */
    fun prompt(width: Int, height: Int): String =
        "这张图宽 $width、高 $height 像素，坐标原点在左上角，x 向右、y 向下。" +
            "corners 按图里看到的左上 tl、右上 tr、右下 br、左下 bl 给出；被画面裁掉的角，给出画面边上的估计位置。"

    /** 回答里的 JSON（可带 ``` 围栏或前后的话）；读不出四个有限数的角就是 null。 */
    fun parse(text: String, width: Int? = null, height: Int? = null): PhotoCloudAssistAnswer? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val json = runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() ?: return null
        // The prompt specifies upright pixels. Never infer units from magnitudes.
        for ((key, expected) in listOf("rotation" to 0, "width" to width, "height" to height)) {
            if (json.has(key) && (expected == null || (json.opt(key) as? Number)?.toDouble() != expected.toDouble())) return null
        }
        var range: Int? = null
        for (key in listOf("unit", "units", "coordinateUnit", "coordinate_space", "coordinateSpace")) {
            if (!json.has(key)) continue
            val next = when ((json.opt(key) as? String)?.lowercase()) {
                "px", "pixel", "pixels" -> 0
                "0-1", "0–1", "normalized_0_1", "normalized_1", "[0,1]" -> 1
                "0-1000", "0–1000", "normalized_0_1000", "normalized_1000", "[0,1000]" -> 1000
                else -> return null
            }
            if (range != null && range != next) return null
            range = next
        }
        var sx = 1.0
        var sy = 1.0
        if (range != null && range > 0) {
            if (width == null || height == null || width <= 0 || height <= 0) return null
            sx = width.toDouble() / range
            sy = height.toDouble() / range
        }
        val corners = json.optJSONObject("corners") ?: return null
        val points = listOf("tl", "tr", "br", "bl").map { name ->
            val pair = corners.optJSONArray(name) ?: return null
            if (pair.length() != 2) return null
            val x = (pair.opt(0) as? Number)?.toDouble() ?: return null
            val y = (pair.opt(1) as? Number)?.toDouble() ?: return null
            if (!x.isFinite() || !y.isFinite()) return null
            Pt(x * sx, y * sy)
        }
        return PhotoCloudAssistAnswer(points)
    }

    /**
     * 本机核对（照 iOS PhotoScanCloudAssist.validated）：四角都在 [width] × [height] 的小图内（出图不超过 2%，再夹回图内）、
     * 按模型给的顺序已经是顺时针的凸四边形（不替它重排，逆时针或交叉的直接丢）、面积 ≥ 整图的 10%。
     * 合格就用 [toPhoto]（小图像素 → 照片像素）换算，保持原顺序返回；否则 null。
     */
    fun accept(answer: PhotoCloudAssistAnswer, width: Int, height: Int, toPhoto: (Pt) -> Pt): Quad? {
        if (width <= 0 || height <= 0 || answer.corners.size != 4) return null
        val w = width.toDouble()
        val h = height.toDouble()
        val slackX = w * MAX_OUTSIDE_FRACTION
        val slackY = h * MAX_OUTSIDE_FRACTION
        for (p in answer.corners) {
            if (!p.x.isFinite() || !p.y.isFinite()) return null
            if (p.x < -slackX || p.x > w + slackX || p.y < -slackY || p.y > h + slackY) return null
        }
        val clamped = answer.corners.map { Pt(min(max(it.x, 0.0), w), min(max(it.y, 0.0), h)) }
        val (tl, tr, br, bl) = clamped
        if (tl.x + bl.x >= tr.x + br.x || tl.y + tr.y >= bl.y + br.y) return null
        val local = Quad(clamped)
        // 屏幕坐标（y 向下）里顺时针：面积为正。
        if (!local.isConvex || local.signedArea <= 0) return null
        if (local.signedArea < w * h * MIN_AREA_FRACTION) return null
        val mapped = local.corners.map(toPhoto)
        if (mapped.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        return Quad(mapped)
    }
}

/** 发请求的口，测试里换成 Mock（自动化测试不碰网络、不用密钥）。 */
fun interface PhotoCloudAssistTransport {
    /** POST [body] 到 [url]，返回状态码和正文。 */
    suspend fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String>
}

private class HttpPhotoCloudAssistTransport : PhotoCloudAssistTransport {
    override suspend fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MILLIS
                readTimeout = TIMEOUT_MILLIS
                doOutput = true
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            try {
                connection.outputStream.use { it.write(body.toByteArray()) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                status to (stream?.use { it.readBytes() }?.decodeToString().orEmpty())
            } finally {
                connection.disconnect()
            }
        }

    private companion object {
        const val TIMEOUT_MILLIS = 60_000
    }
}

/** 一张要问云端的小图：JPEG、它的宽高，和“小图像素 → 照片像素”的换算。 */
class PhotoCloudAssistImage(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val toPhoto: (Pt) -> Pt
)

/**
 * 一页要问云端的请求：[key] 是页 id；[prepare] 在轮到它时才生成小图（一次只留一张在内存里），
 * 拿不到（照片没了）就返回 null。
 */
class PhotoCloudAssistRequest(val key: String, val prepare: suspend () -> PhotoCloudAssistImage?)

/**
 * 云端建议框。构造时给配置；[suggest] 失败（没配置、网络、没读懂、核对不过）一律返回 null，
 * 不抛错、不提示。
 */
class PhotoCloudAssistService(
    private val configuration: DirectAIConfiguration,
    private val transport: PhotoCloudAssistTransport = HttpPhotoCloudAssistTransport(),
    private val meter: AIUsageMeter = AIUsageMeter()
) {
    /** 问一次，返回换算回照片坐标的建议四角；任何一步不成就是 null。 */
    suspend fun suggest(image: PhotoCloudAssistImage): Quad? {
        if (!canSend(configuration)) return null
        return try {
            val system = PhotoCloudAssistProtocol.SYSTEM_PROMPT
            val question = PhotoCloudAssistProtocol.prompt(image.width, image.height)
            val (url, headers, rawBody) = ComicVisionAIService.request(configuration, system, question, image.jpeg)
            val body = withoutThinking(configuration, rawBody)
            counted(system + question, image) { transport.post(url, headers, body) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 一次 send 记一次用量（功能“拍照辅助”，[AIFeature.PHOTO_ASSIST]），也是整个服务里唯一发请求的地方。
     * 收到正文和识别出有效建议分开计数。只检查一次四角，使用者是否采纳由校对界面决定。
     */
    private suspend fun counted(
        inputText: String, image: PhotoCloudAssistImage, send: suspend () -> Pair<Int, String>
    ): Quad? = declaringAIFeature(AIFeature.PHOTO_ASSIST) {
        meter.track(usageTarget(configuration), inputText) { counted ->
            val (status, body) = send()
            if (status !in 200..299) {
                counted.refused()
                return@track null
            }
            counted.transportSucceeded = true
            counted.usage = AIUsageAccumulator.ofBody(configuration.style.usageWire, body)
            val text = ComicVisionAIService.answerText(body, configuration.style) ?: return@track null
            counted.received = { text }
            val answer = PhotoCloudAssistProtocol.parse(text, image.width, image.height) ?: return@track null
            val valid = PhotoCloudAssistProtocol.accept(answer, image.width, image.height, image.toPhoto)
            counted.succeeded = valid != null
            valid
        }
    }

    companion object {
        /** 能把图片发出去的配置：不是账号登录型、地址是 https、模型和密钥齐全。 */
        fun canSend(configuration: DirectAIConfiguration): Boolean =
            ComicVisionAIService.canSendPictures(configuration) &&
                configuration.endpoint.startsWith("https://", ignoreCase = true) &&
                configuration.model.isNotBlank() && configuration.apiKey.isNotBlank()

        /** 现在配置好的看图模型；没有或发不了图片就是 null（开关再开也不会发）。 */
        fun configuration(settings: AndroidTranslationSettingsStore): DirectAIConfiguration? =
            settings.aiFeatureConfiguration()?.direct?.takeIf { canSend(it) }

        /** DeepSeek 和豆包要关思考（默认思考会把输出额度都花掉、正文为空，同 iOS）；别的服务商不认这个字段，原样。 */
        fun withoutThinking(configuration: DirectAIConfiguration, body: String): String {
            if (configuration.kind == AIProviderKind.GEMINI) {
                val extra = AIRequestTuning.extraFields(configuration.kind, configuration.style, configuration.model, null, quick = true)
                val json = JSONObject(body)
                extra.keys().forEach { json.put(it, extra.get(it)) }
                return json.toString()
            }
            val thinks = configuration.kind == AIProviderKind.DEEPSEEK || configuration.kind == AIProviderKind.DOUBAO
            if (!thinks || configuration.style != AIAPIStyle.CHAT_COMPLETIONS) return body
            return runCatching {
                JSONObject(body).put("thinking", JSONObject().put("type", "disabled")).toString()
            }.getOrDefault(body)
        }

        /**
         * 把摆正后的照片缩到长边 ≤[PhotoCloudAssistProtocol.MAX_SIDE] 并压成 JPEG。
         * [toPhoto]：缩好的小图里的像素 → 照片像素。这里只有缩放因子，方向换算由调用方叠加：
         * 先 `scale`，再做摆正的逆变换。返回 null 表示压缩失败。
         */
        fun shrink(upright: Bitmap, toPhotoFromUpright: (Pt) -> Pt): PhotoCloudAssistImage? {
            val longSide = max(upright.width, upright.height)
            val scale = min(1.0, PhotoCloudAssistProtocol.MAX_SIDE.toDouble() / longSide)
            val width = max(1, (upright.width * scale).toInt())
            val height = max(1, (upright.height * scale).toInt())
            val small = if (scale < 1.0) Bitmap.createScaledBitmap(upright, width, height, true) else upright
            return try {
                val jpeg = ByteArrayOutputStream().use { output ->
                    if (!small.compress(Bitmap.CompressFormat.JPEG, PhotoCloudAssistProtocol.JPEG_QUALITY, output)) return null
                    output.toByteArray()
                }
                val back = 1.0 / scale
                PhotoCloudAssistImage(jpeg, width, height) { p -> toPhotoFromUpright(Pt(p.x * back, p.y * back)) }
            } finally {
                if (small !== upright) small.recycle()
            }
        }

        /** 摆正一张图：顺时针转 [quarterTurns] 个 90°（给没有现成摆正图时用）。 */
        fun turned(bitmap: Bitmap, quarterTurns: Int): Bitmap {
            val turns = ((quarterTurns % 4) + 4) % 4
            if (turns == 0) return bitmap
            return Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height,
                Matrix().apply { postRotate(90f * turns) }, true
            )
        }
    }
}

/**
 * 校对页处理完后的云端建议：[requests] 逐张（同时只一个）发，每张得到建议就调 [onSuggestion]。
 * [enabled] 每张前再看一次（用户中途关掉开关就停）。任何一张出错只跳过它。
 */
class PhotoCloudAssistRunner(
    private val service: PhotoCloudAssistService,
    private val enabled: () -> Boolean
) {
    suspend fun run(requests: List<PhotoCloudAssistRequest>, onSuggestion: (key: String, quad: Quad) -> Unit) {
        for (request in requests) {
            if (!enabled()) return
            val image = try {
                request.prepare()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: continue
            val quad = service.suggest(image) ?: continue
            if (enabled()) onSuggestion(request.key, quad)
        }
    }
}

package com.jerreader.shared.ui

import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.LocaleList
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jerreader.shared.domain.LanguageCode
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 2.8.0: the card's paragraph as a `TextView` (see the expect). Everything
 * that costs a layout (size, line height, locale, breaking, justification) is
 * applied only when it changes, so the ink dot's pulse, which arrives every
 * frame through [inkDotAlpha], only redraws.
 */
@Composable
internal actual fun CardParagraphText(
    text: String,
    language: LanguageCode?,
    accessibilityText: String,
    modifier: Modifier,
    inkDotAlpha: (() -> Float)?
) {
    val density = LocalDensity.current
    val textSize = with(density) { 17.sp.toPx() }
    val lineHeight = with(density) { 25.5.sp.toPx() }
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val accent = jerreaderPalette.accent.toArgb()
    val dotWidth = with(density) { 9.sp.toPx() }
    val dotDiameter = with(density) { 6.sp.toPx() }
    val dot = remember(accent, dotWidth, dotDiameter) { InkDotSpan(accent, dotWidth, dotDiameter) }
    val cjk = remember(text) { isMostlyCjkText(text) }
    val settings = ParagraphSettings(textSize, lineHeight, color, languageTag(language), cjk)
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            TextView(context).apply {
                setPadding(0, 0, 0, 0)
                includeFontPadding = false
                setBackgroundColor(AndroidColor.TRANSPARENT)
                // A long press selects any part; only the header drags the card.
                setTextIsSelectable(true)
            }
        },
        update = { view ->
            val applied = view.tag as? AppliedParagraph
            if (applied?.settings != settings) {
                view.applySettings(settings)
            }
            val showsDot = inkDotAlpha != null
            if (applied == null || applied.text != text || applied.showsDot != showsDot || applied.dot !== dot) {
                view.setText(paragraph(text, showsDot, dot), TextView.BufferType.SPANNABLE)
            }
            view.tag = AppliedParagraph(settings, text, showsDot, dot)
            if (inkDotAlpha != null) {
                dot.alpha = inkDotAlpha().coerceIn(0f, 1f)
                view.invalidate()
            }
            // TalkBack and the instrumented tests read this view by its description (译文：…, 原文：…).
            if (view.contentDescription != accessibilityText) view.contentDescription = accessibilityText
        }
    )
}

private data class ParagraphSettings(
    val textSize: Float,
    val lineHeight: Float,
    val color: Int,
    val languageTag: String?,
    val cjk: Boolean
)

private class AppliedParagraph(
    val settings: ParagraphSettings,
    val text: String,
    val showsDot: Boolean,
    val dot: InkDotSpan
)

private fun languageTag(language: LanguageCode?): String? = when (language) {
    LanguageCode.JAPANESE -> "ja"
    LanguageCode.CHINESE_SIMPLIFIED -> "zh-CN"
    LanguageCode.ENGLISH -> "en"
    null -> null
}

private fun TextView.applySettings(settings: ParagraphSettings) {
    setTextColor(settings.color)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, settings.textSize)
    if (Build.VERSION.SDK_INT >= 28) {
        setLineHeight(settings.lineHeight.roundToInt())
    } else {
        // What setLineHeight does from API 28: the extra over the font's own line.
        setLineSpacing(max(0f, settings.lineHeight - paint.getFontMetricsInt(null)), 1f)
    }
    textLocales = LocaleList(
        settings.languageTag?.let(Locale::forLanguageTag) ?: Locale.getDefault()
    )
    hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    if (settings.cjk) {
        // Greedy: no line gives characters to the next to even the paragraph out.
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        // Between characters, to both edges, the last line natural (Android 15).
        if (Build.VERSION.SDK_INT >= 35) justificationMode = LineBreaker.JUSTIFICATION_MODE_INTER_CHARACTER
    } else {
        breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
        if (Build.VERSION.SDK_INT >= 26) justificationMode = LineBreaker.JUSTIFICATION_MODE_NONE
    }
}

/** [text], and the ink dot's one placeholder character after it while it is shown. */
private fun paragraph(text: String, showsDot: Boolean, dot: InkDotSpan): CharSequence {
    if (!showsDot) return text
    return SpannableStringBuilder(text).apply {
        append('​')
        setSpan(dot, length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/**
 * The ink dot after the last character (2.6.0): [width] wide, a circle of
 * [diameter] against its right edge, centred on the text, at [alpha].
 */
private class InkDotSpan(
    private val color: Int,
    private val width: Float,
    private val diameter: Float
) : ReplacementSpan() {
    var alpha: Float = 1f

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        ceil(width).toInt()

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        val radius = diameter / 2f
        val metrics = paint.fontMetrics
        val opacity = (AndroidColor.alpha(color) * alpha.coerceIn(0f, 1f)).roundToInt()
        val dot = Paint(paint).apply {
            isAntiAlias = true
            style = Paint.Style.FILL
            this.color = this@InkDotSpan.color
            this.alpha = opacity
        }
        canvas.drawCircle(x + width - radius, y + (metrics.ascent + metrics.descent) / 2f, radius, dot)
    }
}

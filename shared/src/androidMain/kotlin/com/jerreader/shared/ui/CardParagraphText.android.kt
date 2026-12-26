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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jerreader.shared.domain.LanguageCode
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Match the reader's font.lineHeight + 5. Only the font scales. The TextView and
 * both whole-line window calculations use the same pixel-rounded baseline distance. */
@Composable
fun Density.translationLineHeightPx(): Int {
    val sizePx = CardBodyText.SIZE_SP.sp.toPx()
    val gapPx = 5.dp.toPx()
    return remember(sizePx, gapPx) {
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sizePx }
        (body.getFontMetricsInt(null) + gapPx).roundToInt()
    }
}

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
    inkDotAlpha: (() -> Float)?,
    highlights: List<IntRange>,
    onTapOffset: ((Int) -> Unit)?,
    onCompareSelection: ((Int, Int) -> Unit)?,
    lineHeightSp: Float,
    isTranslation: Boolean
) {
    val callbacks = remember { CardTextCallbacks() }
    callbacks.onTapOffset = onTapOffset
    callbacks.onCompareSelection = onCompareSelection
    val density = LocalDensity.current
    val textSize = with(density) { CardBodyText.SIZE_SP.sp.toPx() }
    val lineHeight = with(density) {
        if (isTranslation) translationLineHeightPx().toFloat() else lineHeightSp.sp.toPx()
    }
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val accent = jerreaderPalette.accent.toArgb()
    val edge = LocalCardInkEdge.current.toArgb()
    // The same wash on 原文 and 译文: the accent at about 28%.
    val washColor = (accent and 0x00FFFFFF) or (72 shl 24)
    val dotWidth = with(density) { 9.sp.toPx() }
    val dotDiameter = with(density) { 6.sp.toPx() }
    val dot = remember(accent, dotWidth, dotDiameter) { InkDotSpan(accent, dotWidth, dotDiameter) }
    val cjk = remember(text) { isMostlyCjkText(text) }
    val settings = ParagraphSettings(textSize, lineHeight, color, languageTag(language), cjk, isTranslation)
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            TextView(context).apply {
                setPadding(0, 0, 0, 0)
                includeFontPadding = false
                setBackgroundColor(AndroidColor.TRANSPARENT)
                // A long press selects any part; only the header drags the card.
                setTextIsSelectable(true)
                installCardTextCallbacks(callbacks)
            }
        },
        update = { view ->
            val applied = view.tag as? AppliedParagraph
            if (applied?.settings != settings) {
                view.applySettings(settings)
            }
            if (applied?.edge != edge) {
                // A centred shadow follows the actual glyph contours, including
                // selected text. It does not change paragraph metrics or spans.
                view.setShadowLayer(if (edge == AndroidColor.TRANSPARENT) 0f else textSize * 0.09f, 0f, 0f, edge)
            }
            val showsDot = inkDotAlpha != null
            if (applied == null || applied.text != text || applied.showsDot != showsDot || applied.dot !== dot ||
                applied.highlights != highlights || applied.washColor != washColor
            ) {
                view.setText(paragraph(text, showsDot, dot, highlights, washColor), TextView.BufferType.SPANNABLE)
            }
            view.tag = AppliedParagraph(settings, text, showsDot, dot, highlights, washColor, edge)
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
    val cjk: Boolean,
    val isTranslation: Boolean
)

private class AppliedParagraph(
    val settings: ParagraphSettings,
    val text: String,
    val showsDot: Boolean,
    val dot: InkDotSpan,
    val highlights: List<IntRange>,
    val washColor: Int,
    val edge: Int
)

/** The two callbacks the view calls, read at the time of the tap (the composable updates them each time). */
private class CardTextCallbacks {
    var onTapOffset: ((Int) -> Unit)? = null
    var onCompareSelection: ((Int, Int) -> Unit)? = null
}

private const val COMPARE_MENU_ID = 0x4a5001

/** A single tap reports its character offset (the touch itself is left to the selection); the menu gets 对照 last. */
private fun TextView.installCardTextCallbacks(callbacks: CardTextCallbacks) {
    val detector = android.view.GestureDetector(
        context,
        object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(event: android.view.MotionEvent): Boolean {
                val handler = callbacks.onTapOffset ?: return false
                if (layout == null || text.isNullOrEmpty()) return false
                handler(getOffsetForPosition(event.x, event.y).coerceIn(0, text.length))
                return false
            }
        }
    )
    setOnTouchListener { _, event ->
        detector.onTouchEvent(event)
        false
    }
    customSelectionActionModeCallback = object : android.view.ActionMode.Callback {
        override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean {
            if (callbacks.onCompareSelection != null && menu.findItem(COMPARE_MENU_ID) == null) {
                menu.add(android.view.Menu.NONE, COMPARE_MENU_ID, 1000, "对照")
            }
            return true
        }

        override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean = true

        override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean {
            if (item.itemId != COMPARE_MENU_ID) return false
            val start = minOf(selectionStart, selectionEnd)
            val end = maxOf(selectionStart, selectionEnd)
            if (start >= 0 && end > start) callbacks.onCompareSelection?.invoke(start, end)
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: android.view.ActionMode) = Unit
    }
}

private fun languageTag(language: LanguageCode?): String? = when (language) {
    LanguageCode.JAPANESE -> "ja"
    LanguageCode.CHINESE_SIMPLIFIED -> "zh-CN"
    LanguageCode.ENGLISH -> "en"
    null -> null
}

private fun TextView.applySettings(settings: ParagraphSettings) {
    setTextColor(settings.color)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, settings.textSize)
    textLocales = LocaleList(
        settings.languageTag?.let(Locale::forLanguageTag) ?: Locale.getDefault()
    )
    if (Build.VERSION.SDK_INT >= 28) {
        // setLineHeight adds space using the base font. Extra fallback metrics for CJK
        // would then add another gap on top of that space. Ruby has its own renderer.
        if (settings.isTranslation) setFallbackLineSpacing(!settings.cjk)
        setLineHeight(settings.lineHeight.roundToInt())
    } else {
        // What setLineHeight does from API 28: the extra over the font's own line.
        setLineSpacing(max(0f, settings.lineHeight - paint.getFontMetricsInt(null)), 1f)
    }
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
private fun paragraph(
    text: String,
    showsDot: Boolean,
    dot: InkDotSpan,
    highlights: List<IntRange>,
    washColor: Int
): CharSequence {
    if (!showsDot && highlights.isEmpty()) return text
    return SpannableStringBuilder(text).apply {
        for (range in highlights) {
            val start = range.first.coerceIn(0, length)
            val end = (range.last + 1).coerceIn(start, length)
            if (end > start) setSpan(android.text.style.BackgroundColorSpan(washColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (showsDot) {
            append('​')
            setSpan(dot, length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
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

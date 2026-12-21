package com.jerreader.android.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.LocaleList
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jerreader.android.lexical.JapaneseReadingFormatter
import com.jerreader.android.lexical.OfflineDictionaryPackageStore
import com.jerreader.shared.ui.isMostlyCjkText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/**
 * Ruby is drawn only in the translated card, never into Readium's document.
 *
 * 2.8.0: every line has the same height, with a band above its text for the
 * readings ([FuriganaLineHeightSpan]), so a reading never touches the line
 * above and lines do not differ in height by whether they hold one; a text
 * that is mostly Japanese or Chinese breaks greedily and, on Android 15,
 * is justified between characters, as the card's other paragraphs
 * (`CardParagraphText`).
 */
@Composable
fun JapaneseFuriganaText(text: String, store: OfflineDictionaryPackageStore, modifier: Modifier = Modifier) {
    val segments by produceState(listOf(JapaneseReadingFormatter.Segment(text)), text, store) {
        value = try { withContext(Dispatchers.Default) { JapaneseReadingFormatter.segments(text, store.japaneseChinese) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { listOf(JapaneseReadingFormatter.Segment(text)) }
    }
    val density = LocalDensity.current
    val size = with(density) { 17.sp.toPx() }
    val lineGap = with(density) { LINE_GAP_DP.dp.toPx() }
    val foreground = MaterialTheme.colorScheme.onSurface.toArgb()
    val annotated = remember(segments, lineGap) {
        val full = segments.joinToString("") { it.text }
        SpannableString(full).apply {
            var offset = 0
            for (segment in segments) {
                segment.reading?.takeIf { it.isNotBlank() && segment.text.isNotEmpty() }?.let { setSpan(FuriganaSpan(it), offset, offset + segment.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                offset += segment.text.length
            }
            if (segments.any { it.text.isNotEmpty() && !it.reading.isNullOrBlank() }) setSpan(FuriganaLineHeightSpan(lineGap), 0, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    val cjk = remember(annotated) { isMostlyCjkText(annotated.toString()) }
    AndroidView(modifier = modifier, factory = { context -> TextView(context).apply {
        setPadding(0, 0, 0, 0); includeFontPadding = false
        setTextIsSelectable(true); setBackgroundColor(android.graphics.Color.TRANSPARENT)
        textLocales = LocaleList(Locale.JAPANESE)
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    } }, update = { view ->
        view.setTextColor(foreground); view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        // The lines' own spacing is the band and the gap of FuriganaLineHeightSpan.
        view.setLineSpacing(0f, 1f)
        val applied = view.tag as? AppliedFurigana
        if (applied?.cjk != cjk) {
            val policy = furiganaLinePolicy(cjk, Build.VERSION.SDK_INT)
            view.breakStrategy = policy.breakStrategy
            if (Build.VERSION.SDK_INT >= 35) {
                view.justificationMode = if (policy.interCharacter) {
                    LineBreaker.JUSTIFICATION_MODE_INTER_CHARACTER
                } else {
                    LineBreaker.JUSTIFICATION_MODE_NONE
                }
            }
        }
        if (applied?.annotated !== annotated) view.text = annotated
        view.tag = AppliedFurigana(annotated, cjk)
        view.contentDescription = text
    })
}

// TextView accepts Layout's API 23 break strategies on every supported
// version. Its current IntDef names the equivalent API 29 LineBreaker constants.
// A fresh TextView defaults to no justification. Only API 35+ can turn on
// inter-character justification, and only those views need it reset on reuse.
internal data class FuriganaLinePolicy(val breakStrategy: Int, val interCharacter: Boolean)

internal fun furiganaLinePolicy(cjk: Boolean, sdk: Int): FuriganaLinePolicy = FuriganaLinePolicy(
    breakStrategy = if (cjk) Layout.BREAK_STRATEGY_SIMPLE else Layout.BREAK_STRATEGY_HIGH_QUALITY,
    interCharacter = cjk && sdk >= 35
)

private class AppliedFurigana(val annotated: CharSequence, val cjk: Boolean)

/** The gap between two lines, under the descent. */
private const val LINE_GAP_DP = 2

/**
 * Gives every line of the text the same height: the base font's own line
 * with a band above it for the readings and [gap] below it. The band is what
 * a reading needs (its font's line and 10% of the text size between it and
 * the characters), and every line has it, so the first line's readings stay
 * inside the view, a line with none is as tall as one with many, and no
 * reading reaches into the line above.
 */
private class FuriganaLineHeightSpan(private val gap: Float) : LineHeightSpan.WithDensity {
    override fun chooseHeight(
        text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt
    ) = Unit

    override fun chooseHeight(
        text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int,
        fm: Paint.FontMetricsInt, paint: TextPaint
    ) {
        val band = rubyBand(paint)
        val below = ceil(gap).toInt()
        fm.ascent -= band
        fm.top -= band
        fm.descent += below
        fm.bottom += below
    }
}

/** What a reading above [paint]'s text needs: its font's line and a tenth of the text size. */
private fun rubyBand(paint: Paint): Int {
    val ruby = Paint(paint).apply { textSize = paint.textSize * .48f }
    return ceil(ruby.fontSpacing + paint.textSize * .10f).toInt()
}

private class FuriganaSpan(private val reading: String) : ReplacementSpan() {
    // The line's height is FuriganaLineHeightSpan's: only the width is this span's.
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val ruby = Paint(paint).apply { textSize = paint.textSize * .48f }
        return ceil(max(paint.measureText(text, start, end), ruby.measureText(reading))).toInt()
    }
    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val ruby = Paint(paint).apply { textSize = paint.textSize * .48f }
        val baseWidth = paint.measureText(text, start, end)
        val rubyWidth = ruby.measureText(reading)
        val width = max(baseWidth, rubyWidth)
        canvas.drawText(text, start, end, x + (width - baseWidth) / 2, y.toFloat(), paint)
        canvas.drawText(reading, x + (width - rubyWidth) / 2, y + paint.fontMetrics.ascent - paint.textSize * .10f, ruby)
    }
}

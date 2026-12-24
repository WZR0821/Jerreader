package com.jerreader.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.ReaderThemeOption
import com.jerreader.shared.ui.jerreaderPalette

/**
 * The preview at the top of 界面主题, drawn from the same coordinate table as iOS
 * (`ThemePreviewMetrics`, R2-i-jia.md): a 344 x 190 picture of two 168 x 190
 * panes, 8 apart, scaled to the row's width. Left, the shelf (big title,
 * the continue-reading card, three covers, a floating tab capsule); right, a
 * reading page (two bar capsules, six lines of text, a selection, a
 * translation window). Colours come from the current accent and paper and
 * follow light or dark; the reading pane takes the reader's paper
 * (white, sepia, cool grey, black). Nothing here can be pressed; TalkBack
 * reads it as one description.
 */
@Composable
internal fun ThemePreviewCard(
    themeTitle: String,
    readerTheme: ReaderThemeOption,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .clearAndSetSemantics { contentDescription = "${themeTitle}主题的界面预览：书架一角和阅读页一角" }
            .testTag("themePreview")
    ) {
        val scale = remember(maxWidth, density) { PreviewScale(maxWidth.value / PREVIEW_WIDTH, density) }
        Box(Modifier.fillMaxWidth().height(scale.dp(PREVIEW_HEIGHT))) {
            ShelfPane(scale, Modifier.offset(0.dp, 0.dp))
            ReaderPane(scale, readerTheme, Modifier.offset(scale.dp(PANE_WIDTH + PANE_GAP), 0.dp))
        }
    }
}

private const val PREVIEW_WIDTH = 344f
private const val PREVIEW_HEIGHT = 190f
private const val PANE_WIDTH = 168f
private const val PANE_GAP = 8f

/** One scale for the whole picture: every size, radius, stroke and type size is multiplied by it. */
private class PreviewScale(val factor: Float, private val density: Density) {
    fun dp(value: Float): Dp = (value * factor).dp
    fun sp(value: Float): TextUnit = with(density) { (value * factor).dp.toSp() }
}

private fun Modifier.rect(s: PreviewScale, x: Float, y: Float, w: Float, h: Float): Modifier =
    offset(s.dp(x), s.dp(y)).size(s.dp(w), s.dp(h))

@Composable
private fun PreviewText(
    s: PreviewScale,
    text: String,
    x: Float,
    y: Float,
    size: Float,
    weight: FontWeight,
    color: Color,
    family: FontFamily? = null
) {
    Text(
        text,
        modifier = Modifier.offset(s.dp(x), s.dp(y)),
        style = TextStyle(
            fontSize = s.sp(size),
            lineHeight = s.sp(size * 1.2f),
            fontWeight = weight,
            fontFamily = family,
            color = color,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both)
        ),
        maxLines = 1,
        softWrap = false
    )
}

/** A pane: rounded 16, 0.75 line stroke, filled with [background]. */
@Composable
private fun PreviewPane(s: PreviewScale, background: Color, modifier: Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(s.dp(16f))
    Box(
        modifier
            .size(s.dp(PANE_WIDTH), s.dp(PREVIEW_HEIGHT))
            .background(background, shape)
            .border(s.dp(0.75f), jerreaderPalette.line, shape)
            .clip(shape)
    ) { content() }
}

/** A light-mode only soft shadow, as iOS draws it on the capsule and the window. */
private fun Modifier.previewShadow(s: PreviewScale, shape: Shape, alpha: Float, radius: Float, dark: Boolean): Modifier =
    if (dark) this else shadow(
        s.dp(radius), shape, clip = false,
        ambientColor = Color(0xFF1B2433).copy(alpha = alpha), spotColor = Color(0xFF1B2433).copy(alpha = alpha)
    )

@Composable
private fun ShelfPane(s: PreviewScale, modifier: Modifier) {
    val colors = jerreaderPalette
    val primary = MaterialTheme.colorScheme.onSurface
    PreviewPane(s, colors.canvas, modifier) {
        PreviewText(s, "书架", 14f, 12f, 22f, FontWeight.Bold, primary)
        // 继续阅读 card
        Box(
            Modifier
                .rect(s, 12f, 46f, 144f, 48f)
                .clip(RoundedCornerShape(s.dp(10f)))
                .background(Brush.linearGradient(listOf(colors.accentDeep, colors.ink), Offset.Zero, Offset.Infinite))
        )
        PreviewText(s, "继续阅读", 22f, 53f, 7.5f, FontWeight.SemiBold, Color.White.copy(alpha = 0.76f))
        PreviewText(s, "こころ", 22f, 64f, 12f, FontWeight.SemiBold, Color.White, FontFamily.Serif)
        Box(Modifier.rect(s, 22f, 83f, 124f, 3f).background(Color.White.copy(alpha = 0.22f), CircleShape))
        Box(Modifier.rect(s, 22f, 83f, 124f * 0.42f, 3f).background(Color.White, CircleShape))
        // three covers
        val coverFills = listOf(colors.accent, colors.ink, colors.accent.copy(alpha = 0.4f))
        listOf(12f, 63f, 114f).forEachIndexed { index, x ->
            val coverShape = RoundedCornerShape(s.dp(4f))
            Box(Modifier.rect(s, x, 104f, 42f, 56f).background(coverFills[index], coverShape))
            Box(Modifier.rect(s, x, 104f, 3f, 56f).background(Color.White.copy(alpha = 0.22f)))
            Box(
                Modifier.rect(s, x + 10f, 104f + 12f, 42f - 16f, 3f)
                    .background(Color.White.copy(alpha = 0.5f), RoundedCornerShape(s.dp(1f)))
            )
            Box(
                Modifier.rect(s, x + 10f, 104f + 19f, 42f - 24f, 3f)
                    .background(Color.White.copy(alpha = 0.3f), RoundedCornerShape(s.dp(1f)))
            )
        }
        // floating tab capsule
        val capsule = CircleShape
        Box(
            Modifier
                .rect(s, 16f, 166f, 136f, 20f)
                .previewShadow(s, capsule, alpha = 0.12f, radius = 4f, dark = colors.isDark)
                .background(colors.paper.copy(alpha = 0.94f), capsule)
                .border(s.dp(0.5f), colors.line, capsule)
        )
        // selected block 38 x 16 centred on the first item (x = 40)
        Box(Modifier.rect(s, 40f - 19f, 168f, 38f, 16f).background(colors.accentFill, CircleShape))
        listOf(40f, 84f, 128f).forEachIndexed { index, cx ->
            Box(
                Modifier.rect(s, cx - 4f, 172f, 8f, 8f).background(
                    if (index == 0) colors.accent else primary.copy(alpha = 0.38f),
                    RoundedCornerShape(s.dp(2.5f))
                )
            )
        }
    }
}

internal fun readerPaper(theme: ReaderThemeOption): Color = when (theme) {
    ReaderThemeOption.LIGHT -> Color(0xFFFFFFFF)
    ReaderThemeOption.SEPIA -> Color(0xFFFAF4E8)
    ReaderThemeOption.COOL_GRAY -> Color(0xFFEEF3F8)
    ReaderThemeOption.DARK -> Color(0xFF000000)
}

@Composable
private fun ReaderPane(s: PreviewScale, theme: ReaderThemeOption, modifier: Modifier) {
    val colors = jerreaderPalette
    val paper = readerPaper(theme)
    val ink = if (theme == ReaderThemeOption.DARK) Color.White else Color(0xFF121212)
    val primary = MaterialTheme.colorScheme.onSurface
    PreviewPane(s, paper, modifier) {
        // top bar capsules
        Box(
            Modifier.rect(s, 8f, 8f, 78f, 16f)
                .background(ink.copy(alpha = 0.07f), CircleShape)
                .border(s.dp(0.5f), ink.copy(alpha = 0.14f), CircleShape)
        )
        Box(
            Modifier.rect(s, 112f, 8f, 48f, 16f)
                .background(ink.copy(alpha = 0.07f), CircleShape)
                .border(s.dp(0.5f), ink.copy(alpha = 0.14f), CircleShape)
        )
        Canvas(Modifier.rect(s, 16f, 13f, 6f, 6f)) {
            val stroke = 1.2f * s.factor * density
            drawLine(ink.copy(alpha = 0.7f), Offset(0f, 0f), Offset(size.width, size.height), stroke, StrokeCap.Round)
            drawLine(ink.copy(alpha = 0.7f), Offset(size.width, 0f), Offset(0f, size.height), stroke, StrokeCap.Round)
        }
        Box(Modifier.rect(s, 30f, 14f, 46f, 4f).background(ink.copy(alpha = 0.32f), CircleShape))
        listOf(123f, 136f, 149f).forEach { x ->
            Box(Modifier.rect(s, x, 14f, 4f, 4f).background(ink.copy(alpha = 0.5f), CircleShape))
        }
        // selection, then six lines of text
        Box(Modifier.rect(s, 12f, 57f, 100f, 8f).background(colors.accentFill, RoundedCornerShape(s.dp(2f))))
        listOf(144f, 138f, 144f, 120f, 144f, 96f).forEachIndexed { i, w ->
            Box(Modifier.rect(s, 12f, 36f + 12f * i, w, 4f).background(ink.copy(alpha = 0.3f), CircleShape))
        }
        // translation window
        val windowShape = RoundedCornerShape(s.dp(14f))
        Box(
            Modifier.rect(s, 12f, 102f, 144f, 72f)
                .previewShadow(s, windowShape, alpha = 0.16f, radius = 6f, dark = colors.isDark)
                .background(colors.paper, windowShape)
                .border(s.dp(0.5f), colors.line, windowShape)
        )
        Box(Modifier.rect(s, 66f, 108f, 36f, 3f).background(primary.copy(alpha = 0.22f), CircleShape))
        PreviewText(s, "言葉", 22f, 116f, 12f, FontWeight.Bold, primary)
        Box(Modifier.rect(s, 22f, 135f, 104f, 4f).background(primary.copy(alpha = 0.32f), CircleShape))
        Box(Modifier.rect(s, 22f, 144f, 76f, 4f).background(primary.copy(alpha = 0.20f), CircleShape))
        Box(
            Modifier.rect(s, 108f, 154f, 40f, 14f).background(colors.accentFill, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "详细",
                style = TextStyle(
                    fontSize = s.sp(7f), lineHeight = s.sp(8.4f), fontWeight = FontWeight.SemiBold, color = colors.accent,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both)
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

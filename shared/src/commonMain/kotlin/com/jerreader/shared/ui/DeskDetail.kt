package com.jerreader.shared.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.library.LibraryBook
import kotlin.math.*

@Composable
internal fun DeskDetail(book: LibraryBook?, info: DeskContent, remaining: String?, visible: Float,
                        pad: Boolean, open: () -> Unit, add: () -> Unit, restore: () -> Unit, filled: Float, tagAlpha: Float) {
    val p = jerreaderPalette.store
    val compact = visible < 150
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact || book == null) 3.dp else 6.dp)) {
        if (book == null) {
            Text("把第一本书放进来", fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = p.paperText)
            Text("EPUB、PDF、TXT、DOCX、漫画", fontSize = 11.sp, lineHeight = 13.sp, color = p.paperText)
            Text("本机保存，不会上传", fontSize = 11.sp, lineHeight = 13.sp, color = p.paperText)
            Spacer(Modifier.weight(1f))
            DeskButton("导入书籍", add)
            Text("从备份恢复", Modifier.clickable(onClick = restore), fontSize = 12.sp, lineHeight = 16.sp, color = p.paperText)
        } else {
            if (info.translation != null) {
                Text(info.translation, Modifier.fillMaxWidth().graphicsLayer {
                    alpha = tagAlpha
                    translationY = (1 - tagAlpha) * 8.dp.toPx()
                }
                    // SwiftUI adds line spacing only between lines. Compose
                    // already includes it in the first and last line boxes.
                    .background(p.highlight, RoundedCornerShape(p.radii.homeTranslation.dp))
                    .padding(horizontal = 6.dp, vertical = if (pad) 3.5.dp else 4.dp),
                    style = TextStyle(lineHeightStyle = ExactSystemLineHeight),
                    color = p.paperText, fontSize = if (pad) 16.sp else 13.sp, lineHeight = if (pad) 24.sp else 19.5.sp,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = if (compact) 2 else max(2, ((visible - 110) / (if (pad) 24f else 19.5f)).toInt()))
            } else if (!book.author.isNullOrEmpty()) {
                Text(book.author, color = p.paperSecondary, fontSize = if (pad) 16.sp else 13.sp,
                    lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(book.title, Modifier.fillMaxWidth().testTag("home-title"), color = p.paperText, maxLines = 2,
                style = TextStyle(lineHeightStyle = ExactSystemLineHeight), overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 16.sp)
            if (book.lastOpenedAtEpochMillis == null || book.homeVolume.finished) {
                Text(if (book.lastOpenedAtEpochMillis == null) "还没开始" else "已读完",
                    color = p.paperText, fontSize = 12.sp, lineHeight = 16.sp)
            } else if (!compact) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                if (!info.chapter.isNullOrEmpty()) Text(info.chapter, Modifier.weight(1f, fill = false), color = p.paperSecondary,
                    fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (remaining != null) Text(remaining, color = p.paperSecondary, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DeskButton(book.homeVolume.button, open)
                Spacer(Modifier.weight(1f))
                if (book.lastOpenedAtEpochMillis != null) Text((filled * 100).roundToInt().toString() + "%",
                    fontSize = 13.sp, color = p.paperText, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun DeskButton(text: String, action: () -> Unit) {
    Box(Modifier.height(32.dp).storeButtonFill().testTag("home-primary").clickable(onClick = action)
        .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(text, color = jerreaderPalette.store.buttonText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

@Composable
internal fun HomeQuotation(text: String, vertical: Boolean, pad: Boolean, column: HomeColumnContent) {
    val p = jerreaderPalette.store
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth.value
        val height = maxHeight.value
        val sizes = listOf(1.25f, 1.12f, 1f, .88f, .8f).map { it * if (pad) 22 else 16 }
        val value = text.replace('\n', ' ')
        if (vertical) {
            val columnHeight = max(0f, height - 8)
            val f = sizes.firstOrNull { (columnHeight / it).toInt() * (width / (it * 1.75f)).toInt() >= value.length } ?: sizes.last()
            val n = max(1, (columnHeight / f).toInt())
            val count = max(1, (width / (f * 1.75f)).toInt())
            val clipped = if (n * count < value.length) value.take(n * count - 1).trimEnd { it.isHighSurrogate() } + "…" else value
            val lines = remember(clipped, n) {
                buildList {
                    var start = 0
                    while (start < clipped.length) {
                        var end = min(start + n, clipped.length)
                        if (clipped[end - 1].isHighSurrogate() && end < clipped.length) end += 1
                        add(clipped.substring(start, end))
                        start = end
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                for (line in lines.asReversed()) Box(Modifier.width((f * 1.75f).dp), contentAlignment = Alignment.TopCenter) {
                    Spacer(Modifier.size((f * 1.38f).dp, min(height, f * line.length + 8).dp)
                        .background(p.highlight, RoundedCornerShape(JerreaderRadius.highlight)))
                    column(line, f, p.paperText, Modifier.fillMaxHeight().padding(vertical = 4.dp))
                }
            }
        } else {
            val measurer = rememberTextMeasurer()
            val highlighted = remember(value, p.highlight) {
                buildAnnotatedString { withStyle(SpanStyle(background = p.highlight)) { append(value) } }
            }
            val candidates = sizes.map { f ->
                TextStyle(fontSize = f.sp, lineHeight = (f * 1.55f).sp, fontFamily = FontFamily.Serif)
            }
            val room = constraints.copy(minHeight = 0, minWidth = 0)
            // Fit against actual glyph widths, including mixed Japanese/Latin runs.
            val fitted = candidates.firstOrNull { style ->
                !measurer.measure(highlighted, style, constraints = room).hasVisualOverflow
            } ?: candidates.last()
            Text(highlighted, color = p.paperText, style = fitted, overflow = TextOverflow.Ellipsis)
        }
    }
}

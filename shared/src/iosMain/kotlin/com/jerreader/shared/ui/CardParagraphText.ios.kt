package com.jerreader.shared.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import com.jerreader.shared.domain.LanguageCode

/**
 * The shared framework's stand-in (2.8.0): Compose `Text`, selectable, with
 * the ink dot as inline content. The iOS app draws these paragraphs itself
 * (SwiftUI `JerreaderParagraphText`, a UIKit text view that justifies CJK);
 * this exists so the shared UI compiles for the iOS targets.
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
    val accent = jerreaderPalette.accent
    val showsDot = inkDotAlpha != null
    val shown = remember(text, showsDot) {
        buildAnnotatedString {
            append(text)
            if (showsDot) appendInlineContent(INK_DOT_ID, "\u200B")
        }
    }
    val inline = if (inkDotAlpha != null) {
        mapOf(
            INK_DOT_ID to InlineTextContent(
                Placeholder(width = 9.sp, height = 6.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter)
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.height / 2f
                    drawCircle(
                        color = accent,
                        radius = radius,
                        center = Offset(size.width - radius, size.height / 2f),
                        alpha = inkDotAlpha().coerceIn(0f, 1f)
                    )
                }
            }
        )
    } else {
        emptyMap()
    }
    SelectionContainer {
        Text(
            text = shown,
            modifier = modifier.semantics { contentDescription = accessibilityText },
            style = MaterialTheme.typography.bodyLarge.copy(
                lineHeight = 25.5.sp,
                localeList = cardLocale(language)
            ),
            color = MaterialTheme.colorScheme.onSurface,
            inlineContent = inline
        )
    }
}

private const val INK_DOT_ID = "translation-ink-dot"

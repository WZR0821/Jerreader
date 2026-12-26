package com.jerreader.android.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.ui.JerreaderEyebrow
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.TranslationCardTextButton
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.plainTertiary

// The comic's own pieces of the 2.6.0 translation card (CARD_REDESIGN §4,
// §5): 让 AI 看图's panel, the sound effect's dictionary entry and 原文修订's
// dialog for when the card has no room to edit in place. iOS draws the same
// in ComicCardViews.swift.

/**
 * 让 AI 看图 under the translation (2.6.0): an inset panel 12 under it (the
 * muted surface at 55%, the text colour at 6% on dark; radius 14, padding
 * 12) under the eyebrow AI 看图. While it works, a small spinner and AI 正在
 * 看图…; then what the AI read, its translation and note, and, when it read
 * something other than the card, ✎ 填入原文修订, which opens 原文修订 with
 * that text — saved only once the reader sends it. Or why it could not, with
 * 重试. It scrolls into view as it changes.
 */
@Composable
internal fun ComicVisionPanel(session: ComicReaderSession, card: ComicCardState, vision: ComicVisionPhase) {
    val palette = jerreaderPalette
    val requester = remember { BringIntoViewRequester() }
    // The header can still be changing height when the model request fails.
    // Scroll only once the body has placed the new panel and its action.
    LaunchedEffect(vision) {
        androidx.compose.runtime.withFrameNanos { }
        requester.bringIntoView()
    }
    val shape = RoundedCornerShape(JerreaderRadius.control)
    // Isolate the failure message from the page showing through the card.
    val fill = if (vision is ComicVisionPhase.Failed) {
        palette.paper
    } else if (palette.isDark) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    } else {
        palette.mutedSurface.copy(alpha = palette.mutedSurface.alpha * 0.55f)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Keep both the original translation and the action clear of the
            // scroll fades, even when the balloon leaves only a short window.
            .padding(top = if (vision is ComicVisionPhase.Failed) 0.dp else 2.dp)
            .then(if (vision is ComicVisionPhase.Failed) Modifier else Modifier.bringIntoViewRequester(requester))
            .background(fill, shape)
            .padding(horizontal = 12.dp, vertical = if (vision is ComicVisionPhase.Failed) 6.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (vision) {
            ComicVisionPhase.Loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.8.dp, color = palette.accent)
                Text("AI 正在看图…", fontSize = 13.sp, lineHeight = 16.sp, color = palette.secondaryText)
            }
            is ComicVisionPhase.Answer -> {
                val answer = vision.answer
                // iOS heads the answer only; waiting and failure stand without it.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    JerreaderGlyph(JerreaderIcon.EYE, palette.accent, Modifier.size(12.dp))
                    JerreaderEyebrow("AI 看图")
                }
                if (answer.source.isNotEmpty()) {
                    ComicVisionLabeledText("读出的原文", answer.source, card.sourceLanguage)
                }
                ComicVisionLabeledText("AI 译文", answer.translation, null)
                answer.note?.takeIf(String::isNotBlank)?.let { note ->
                    Text(note, fontSize = 13.sp, lineHeight = 17.sp, color = palette.secondaryText)
                }
                if (answer.source.isNotEmpty() && answer.source != card.block.text) {
                    TranslationCardTextButton(
                        title = "填入原文修订",
                        icon = JerreaderIcon.PENCIL,
                        onClick = { session.beginCorrection(prefill = answer.source) },
                        tag = "comic-vision-fill-revision"
                    )
                }
            }
            is ComicVisionPhase.Failed -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    vision.message, fontSize = 13.sp, lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                )
                TranslationCardTextButton(
                    title = "重试",
                    icon = JerreaderIcon.ARROW_CLOCKWISE,
                    onClick = session::askAIToRead,
                    modifier = Modifier.bringIntoViewRequester(requester),
                    tag = "comic-vision-retry"
                )
            }
        }
    }
}

/** A small secondary title over a 15sp text that can be selected, in [language]'s glyphs. */
@Composable
private fun ComicVisionLabeledText(title: String, text: String, language: LanguageCode?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 12.sp, lineHeight = 14.5.sp, color = jerreaderPalette.secondaryText)
        SelectionContainer {
            Text(
                text,
                style = TextStyle(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    localeList = if (language == LanguageCode.JAPANESE) LocaleList("ja") else null
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

/**
 * A sound effect's dictionary entry (2.6.0, after Yomitan): the headword in
 * 20sp semibold with Japanese glyphs and its reading in 15sp on the same
 * baseline, then the meanings in 16sp, each behind a hanging 5dp dot, 6
 * apart. 语境查词 is in 更多 (2.2.3).
 */
@Composable
internal fun ComicSoundEntry(lookup: ComicSoundLookup) {
    val palette = jerreaderPalette
    val japanese = LocaleList("ja")
    val dot = MaterialTheme.colorScheme.plainTertiary
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SelectionContainer {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    lookup.headword,
                    modifier = Modifier.alignByBaseline(),
                    style = TextStyle(fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, localeList = japanese),
                    color = MaterialTheme.colorScheme.onSurface
                )
                val reading = lookup.reading?.takeIf { it.isNotBlank() && it != lookup.headword }
                if (reading != null) {
                    Text(
                        reading,
                        modifier = Modifier.alignByBaseline(),
                        style = TextStyle(fontSize = 15.sp, lineHeight = 18.sp, localeList = japanese),
                        color = palette.secondaryText
                    )
                }
            }
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                lookup.definitions.forEach { definition ->
                    Row {
                        Box(
                            Modifier
                                .padding(top = 8.5.dp)
                                .size(5.dp)
                                .background(dot, CircleShape)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            definition,
                            style = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

/**
 * 原文修订 as a dialog (2.6.0, the fallback of CARD_REDESIGN §5.3): when the
 * card has no room above the keyboard to edit in place, or the system text is
 * at an accessibility size. The same words as the card's editor; 手输 is
 * 输入原文 with 翻译, the keyboard already up.
 */
@Composable
internal fun ComicSourceRevisionDialog(
    text: String,
    isManualEntry: Boolean,
    remembers: Boolean,
    canCommit: Boolean,
    onTextChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    isPartial: Boolean = false
) {
    val focus = remember { FocusRequester() }
    com.jerreader.shared.ui.JerreaderAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isManualEntry) "输入原文" else "原文修订") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when {
                        !remembers -> "只翻译这次输入的文字，不会记在这本书里。"
                        isManualEntry -> "输入的原文会记在这本书里，下次点到这里直接用。"
                        isPartial -> "只读到部分，把缺的字补上。改好的原文会记在这本书里。"
                        else -> "改好的原文会记在这本书里，下次点到这里直接用。"
                    }
                )
                // iOS: the alert's own one-line field.
                val palette = jerreaderPalette
                var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
                BasicTextField(
                    value = field.copy(text = text),
                    onValueChange = { typed ->
                        field = typed
                        if (typed.text != text) onTextChange(typed.text)
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                        .semantics { contentDescription = "原文" },
                    textStyle = JerreaderLearningType.body.copy(color = MaterialTheme.colorScheme.onSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(palette.accent),
                    decorationBox = { input ->
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                .background(palette.mutedSurface, RoundedCornerShape(JerreaderRadius.control))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart
                        ) { input() }
                    }
                )
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = canCommit) { Text(if (isManualEntry) "翻译" else "重新翻译") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

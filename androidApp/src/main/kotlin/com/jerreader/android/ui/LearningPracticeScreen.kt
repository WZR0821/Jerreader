package com.jerreader.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.shared.learning.ReadingConfusionItem
import com.jerreader.shared.learning.ReadingConfusionKind
import com.jerreader.shared.learning.ReadingConfusionMap
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderIconTile
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningMotion
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.jerreaderQuoteBar
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary

/** The tools of 练习 and what [LearningPracticeScreen] passes to `onOpen` for each. */
object LearningPracticeTool {
    const val REVIEW_WORDS = "review-words"
    const val REVIEW_SENTENCES = "review-sentences"
    const val CLOZE = "cloze"
    const val GROWTH = "growth"
}

/**
 * iOS `LearningPracticeView` (2.7.0, SPEC §7.2): the single-kind reviews with a scope, then the
 * cloze cards, the growth report and the 困惑地图 when the reading left one. What is due today is
 * on 今天; [counts] only fills the two review rows' detail lines.
 */
@Composable
fun LearningPracticeScreen(
    counts: LearningRecordRepository.ReviewCounts?,
    modifier: Modifier = Modifier,
    confusion: ReadingConfusionMap? = null,
    onOpen: (String) -> Unit
) {
    val palette = jerreaderPalette
    LearningPage(modifier) {
        item(key = "hint") { LearningHint("单独练一种；今天要复习的内容在“今天”里。") }
        item(key = "tools") {
            val shape = RoundedCornerShape(JerreaderRadius.card)
            Column(Modifier.fillMaxWidth().jerreaderPaperCard(shape).clip(shape)) {
                PracticeToolRow(
                    "词语复习",
                    counts?.let { "到期 ${it.dueWords} · 新 ${it.newWords}，范围可选全部或某本书" } ?: "范围可选全部或某本书",
                    JerreaderIcon.REVIEW, palette.accent, { onOpen(LearningPracticeTool.REVIEW_WORDS) },
                    Modifier.testTag("practice-words")
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "句子与台词复习",
                    counts?.let { "到期 ${it.dueSentences} · 新 ${it.newSentences}，原句或漫画那一格" } ?: "原句或漫画那一格",
                    JerreaderIcon.SENTENCES, palette.jade, { onOpen(LearningPracticeTool.REVIEW_SENTENCES) },
                    Modifier.testTag("practice-sentences")
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "原句挖空", "用收藏的原句回忆词语与表达", JerreaderIcon.NOTE, palette.vermilion,
                    { onOpen(LearningPracticeTool.CLOZE) }, Modifier.testTag("practice-cloze")
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "阅读成长报告", "回顾本周阅读与复习记录", JerreaderIcon.CHART, palette.gold,
                    { onOpen(LearningPracticeTool.GROWTH) }, Modifier.testTag("practice-growth")
                )
            }
        }
        if (confusion != null) {
            item(key = "confusion") { LearningConfusionMapCard(confusion) }
        }
    }
}

/**
 * iOS `LearningConfusionMapCard`: the map on the practice page, naming each
 * item's book. The reader keeps its own card.
 */
@Composable
private fun LearningConfusionMapCard(confusion: ReadingConfusionMap, modifier: Modifier = Modifier) {
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))
            .padding(16.dp)
            .testTag("reading_confusion_map"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JerreaderIconTile(JerreaderIcon.QUESTION, tint = palette.vermilion)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = "困惑地图", style = JerreaderLearningType.headline)
                Text(text = confusion.summary, style = JerreaderLearningType.subheadline, color = secondary)
            }
        }
        confusion.items.forEach { item ->
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(palette.line))
            ConfusionMapItem(item)
        }
        Text(
            text = "只根据重复查词、真实原句和复习结果生成，不调用网络。",
            style = JerreaderLearningType.caption2,
            color = secondary
        )
    }
}

/** One item of the map: the term and its kind chip, the book and reason, then the sentence behind a quote bar. */
@Composable
private fun ConfusionMapItem(item: ReadingConfusionItem, modifier: Modifier = Modifier) {
    val tint = confusionTint(item.kind)
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = item.displayTerm,
                modifier = Modifier.weight(1f).alignByBaseline(),
                style = JerreaderLearningType.body.copy(fontWeight = FontWeight.SemiBold)
            )
            JerreaderLearningChip(text = item.kind.title, modifier = Modifier.alignByBaseline(), tint = tint)
        }
        Text(
            text = if (item.sourceBookTitle.isEmpty()) item.reason else "《${item.sourceBookTitle}》 · ${item.reason}",
            style = JerreaderLearningType.footnote,
            color = secondary
        )
        if (item.sentenceContext.isNotEmpty()) {
            Text(
                text = item.sentenceContext,
                modifier = Modifier.jerreaderQuoteBar(tint.copy(alpha = 0.45f), inset = 10.dp, width = 2.dp),
                style = JerreaderLearningType.footnote,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun confusionTint(kind: ReadingConfusionKind): Color {
    val palette = jerreaderPalette
    return when (kind) {
        ReadingConfusionKind.GRAMMAR -> palette.vermilion
        ReadingConfusionKind.RECALL -> palette.gold
        ReadingConfusionKind.WORD_MEANING -> palette.accent
    }
}

/**
 * A tool row inside its card: a 40 tile, headline over a footnote, and the
 * disclosure chevron; a muted wash while pressed and no scaling, as on iOS.
 */
@Composable
private fun PracticeToolRow(
    title: String,
    detail: String,
    icon: JerreaderIcon,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = jerreaderPalette
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = JerreaderLearningMotion.quick(),
        label = "tool-row-wash"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(palette.mutedSurface.copy(alpha = palette.mutedSurface.alpha * 0.7f * wash))
            }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 68.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        JerreaderIconTile(icon, tint = tint, size = 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(text = title, style = JerreaderLearningType.headline)
            Text(text = detail, style = JerreaderLearningType.footnote, color = MaterialTheme.colorScheme.plainSecondary)
        }
        JerreaderGlyph(JerreaderIcon.CHEVRON_FORWARD, MaterialTheme.colorScheme.plainTertiary, Modifier.size(13.dp))
    }
}

/** The hairline between tool rows, inset past the tile. */
@Composable
private fun PracticeToolDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(start = 68.dp)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(jerreaderPalette.line)
    )
}
